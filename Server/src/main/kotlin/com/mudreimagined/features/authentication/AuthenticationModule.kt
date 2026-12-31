package com.mudreimagined.features.authentication

import com.mudreimagined.shared.config.ServerConfig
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
    single {
        AuthenticationTransport(
            accountService = get(),
            qrLoginService = get(),
            characterService = get(),
            characterCatalog = get(),
            messageBus = get(),
            realmCatalog = getOrNull(),
            devAutoLoginEmail = getOrNull<ServerConfig>()?.devAutoLoginEmail,
            realmLogoutService = getOrNull(),
        )
    }
}
