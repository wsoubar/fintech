import { HttpErrorResponse, HttpInterceptorFn } from '@angular/common/http';
import { inject } from '@angular/core';
import { Router } from '@angular/router';
import { catchError, from, switchMap, throwError } from 'rxjs';
import { Session } from './session';

export const authInterceptor: HttpInterceptorFn = (request, next) => {
  const session = inject(Session);
  const router = inject(Router);
  const token = session.accessToken();
  // Never send a credential to a third-party URL.
  if (!request.url.startsWith('/api/v1/') || !token) return next(request);
  const authorized = request.clone({ setHeaders: { Authorization: `Bearer ${token}` } });
  return next(authorized).pipe(
    catchError((error) => {
      if (!(error instanceof HttpErrorResponse) || error.status !== 401)
        return throwError(() => error);
      return from(session.refresh(token)).pipe(
        catchError((refreshError) => {
          if (!session.authenticated()) void router.navigateByUrl('/entrar');
          return throwError(() => refreshError);
        }),
        switchMap((fresh) =>
          next(request.clone({ setHeaders: { Authorization: `Bearer ${fresh}` } })).pipe(
            catchError((retryError) => {
              if (retryError instanceof HttpErrorResponse && retryError.status === 401) {
                session.expire();
                void router.navigateByUrl('/entrar');
              }
              return throwError(() => retryError);
            }),
          ),
        ),
      );
    }),
  );
};
