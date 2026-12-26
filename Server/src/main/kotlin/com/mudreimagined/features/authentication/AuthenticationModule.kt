package com.mudreimagined.features.authentication

import org.koin.dsl.module

val authenticationModule = module {
    single<AccountRepository> { PostgresAccountRepository(get()) }
    single<AccountService> { DefaultAccountService(get()) }
}
