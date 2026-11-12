package br.com.wsoubar.fintech.events;

import java.time.Duration;
import java.util.*;
import org.apache.kafka.clients.producer.*;
import org.apache.kafka.clients.consumer.*;
import org.apache.kafka.common.serialization.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

@Service
@org.springframework.context.annotation.Lazy
public class EventDelivery implements AutoCloseable {
    public static final String TOPIC="fintech.transfers.v1";
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private KafkaProducer<String,String> producer;
    private KafkaConsumer<String,String> consumer;
    private final Properties producerConfig;
    private final Properties consumerConfig;
    private final ObjectMapper json=new ObjectMapper();
    public EventDelivery(JdbcTemplate jdbc, PlatformTransactionManager manager,
                         @Value("${app.kafka.bootstrap:localhost:9092}") String bootstrap) {
        this.jdbc=jdbc; transaction=new TransactionTemplate(manager);
        var p=new Properties();
        p.put("bootstrap.servers",bootstrap);
        p.put("key.serializer",StringSerializer.class.getName());
        p.put("value.serializer",StringSerializer.class.getName());
        p.put("acks","all"); p.put("enable.idempotence","true");
        p.put("max.block.ms","3000"); p.put("delivery.timeout.ms","5000"); p.put("request.timeout.ms","3000");
        producerConfig=p;
        var c=new Properties();
        c.put("bootstrap.servers",bootstrap);
        c.put("group.id","fintech-transfer-receipts-v1");
        c.put("key.deserializer",StringDeserializer.class.getName());
        c.put("value.deserializer",StringDeserializer.class.getName());
        c.put("enable.auto.commit","false"); c.put("auto.offset.reset","earliest");
        c.put("max.poll.records","20"); c.put("default.api.timeout.ms","5000");
        consumerConfig=c;
    }
    // Não resolver o broker na construção do bean: a API precisa iniciar mesmo sem Kafka/DNS.
    private synchronized KafkaProducer<String,String> producer() {
        if(producer==null) producer=new KafkaProducer<>(producerConfig);
        return producer;
    }
    private KafkaConsumer<String,String> consumer() {
        if(consumer==null) {
            consumer=new KafkaConsumer<>(consumerConfig);
            consumer.subscribe(List.of(TOPIC));
        }
        return consumer;
    }
    public boolean publishOne() {
        return Boolean.TRUE.equals(transaction.execute(tx -> {
            var events=jdbc.query("""
                select id,payload from event_outbox where published_at is null
                and next_attempt_at<=clock_timestamp() order by created_at,id limit 1 for update skip locked
                """,(rs,n) -> new String[]{rs.getString(1),rs.getString(2)});
            if(events.isEmpty()) return false;
            var event=events.getFirst();
            try {
                producer().send(new ProducerRecord<>(TOPIC,event[0],event[1])).get(8,java.util.concurrent.TimeUnit.SECONDS);
                jdbc.update("update event_outbox set published_at=clock_timestamp(),last_error=null where id=?",UUID.fromString(event[0]));
            } catch(Exception ex) {
                if(ex instanceof InterruptedException) Thread.currentThread().interrupt();
                jdbc.update("""
                    update event_outbox set attempts=attempts+1,last_error=?,
                    next_attempt_at=clock_timestamp()+interval '10 seconds' where id=?
                    """,ex.getClass().getSimpleName(),UUID.fromString(event[0]));
            }
            return true;
        }));
    }
    // A única consequência do consumidor é uma caixa de entrada durável, sem movimentar dinheiro.
    public void accept(String payload) {
        tools.jackson.databind.JsonNode event;
        try { event=json.readTree(payload==null ? "" : payload); }
        catch(tools.jackson.core.JacksonException ex) {
            throw new IllegalArgumentException("JSON inválido",ex);
        }
        if(event==null) throw new IllegalArgumentException("Evento vazio");
        if(!"TransferCompleted".equals(event.path("type").asString()) || event.path("version").asInt()!=1)
            throw new IllegalArgumentException("Tipo ou versão de evento inválido");
        UUID id=UUID.fromString(event.path("eventId").asString());
        UUID operation=UUID.fromString(event.path("operationId").asString());
        jdbc.update("insert into consumed_events(event_id,operation_id,payload) values (?,?,?) on conflict do nothing",
            id,operation,payload);
    }
    public synchronized int consume() {
        var records=consumer().poll(Duration.ofMillis(250));
        try {
            for(var record:records) {
                transaction.executeWithoutResult(tx -> {
                    try { accept(record.value()); }
                    catch(IllegalArgumentException ex) {
                        jdbc.update("""
                            insert into event_failures(topic,partition_id,offset_id,payload,error) values (?,?,?,?,?)
                            on conflict do nothing
                            """,record.topic(),record.partition(),record.offset(),record.value(),"Evento inválido");
                    }
                });
            }
            if(!records.isEmpty()) consumer.commitSync();
            return records.count();
        } catch(RuntimeException ex) {
            // poll avança a posição em memória mesmo sem commit: restaurar antes do retry.
            for(var partition:records.partitions())
                consumer.seek(partition,records.records(partition).getFirst().offset());
            throw ex;
        }
    }
    @Override public synchronized void close() {
        if(producer!=null) producer.close(Duration.ofSeconds(2));
        if(consumer!=null) consumer.close(org.apache.kafka.clients.consumer.CloseOptions.timeout(Duration.ofSeconds(2)));
    }
}
