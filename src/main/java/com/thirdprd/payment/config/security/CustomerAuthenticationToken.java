package com.thirdprd.payment.config.security;

import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;

import java.util.Collection;

public class CustomerAuthenticationToken extends AbstractAuthenticationToken {

    private final CustomerPrincipal principal;
    private final String token;

    public CustomerAuthenticationToken(
            CustomerPrincipal principal,
            String token,
            Collection<? extends GrantedAuthority> authorities) {
        super(authorities);
        this.principal = principal;
        this.token = token;
        setAuthenticated(true);
    }

    @Override
    public Object getCredentials() {
        return token;
    }

    @Override
    public Object getPrincipal() {
        return principal;
    }

    public CustomerPrincipal getCustomerPrincipal() {
        return principal;
    }
}
