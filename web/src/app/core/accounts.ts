import { HttpClient } from '@angular/common/http';
import { inject, Injectable } from '@angular/core';
import { firstValueFrom } from 'rxjs';
export interface CustomerAccount {
  id: string;
  status: string;
}
export interface Balance {
  accountId: string;
  amount: string;
  reserved: string;
  available: string;
}
@Injectable({ providedIn: 'root' })
export class Accounts {
  private readonly http = inject(HttpClient);
  me() {
    return firstValueFrom(this.http.get<CustomerAccount>('/api/v1/accounts/me'));
  }
  open() {
    return firstValueFrom(this.http.post<CustomerAccount>('/api/v1/accounts', {}));
  }
  balance() {
    return firstValueFrom(this.http.get<Balance>('/api/v1/accounts/me/balance'));
  }
}
