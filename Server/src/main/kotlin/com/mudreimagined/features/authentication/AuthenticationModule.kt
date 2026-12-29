package com.mudreimagined.features.authentication

import org.koin.dsl.module

val authenticationModule = module {
    single<PasswordHasher> { Pbkdf2PasswordHasher() }
    single<TotpAuthenticator> { Rfc6238TotpAuthenticator() }
    single<ProfanityFilter> { ConfigurableProfanityFilter() }
    single<SmsSender> { ConsoleDevSmsSender() }
    single<PhoneTwoFactorService> { DefaultPhoneTwoFactorService(get()) }
    single<AccountRepository> { PostgresAccountRepository(get()) }
    single<AccountService> { DefaultAccountService(get(), get(), get(), get(), get()) }
    single<QrLoginService> { DefaultQrLoginService(get()) }
    single { AuthenticationTransport(get(), get(), get(), get(), get(), getOrNull()) }
}
