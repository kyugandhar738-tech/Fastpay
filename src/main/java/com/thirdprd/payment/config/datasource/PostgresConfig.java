package com.thirdprd.payment.config.datasource;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.jdbc.DataSourceProperties;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.orm.jpa.EntityManagerFactoryBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.util.HashMap;
import java.util.Map;

@Configuration
@EnableTransactionManagement
@EnableJpaRepositories(
        basePackages = {
                "com.thirdprd.payment.payment.repository",
                "com.thirdprd.payment.order.repository",
                "com.thirdprd.payment.merchant.repository",
                "com.thirdprd.payment.refund.repository",
                "com.thirdprd.payment.idempotency.repository",
                "com.thirdprd.payment.provider.repository",
                "com.thirdprd.payment.customer.repository",
                "com.thirdprd.payment.webhook.repository",
                "com.thirdprd.payment.user.repository",
                "com.thirdprd.payment.audit.repository",
                "com.thirdprd.payment.dispute.repository",
                "com.thirdprd.payment.settlement.repository",
                "com.thirdprd.payment.invoice.repository",
                "com.thirdprd.payment.paymentlink.repository",
                "com.thirdprd.payment.routing.repository",
                "com.thirdprd.payment.ledger.repository",
                "com.thirdprd.payment.outbox.repository"
        },
        entityManagerFactoryRef = "postgresEntityManagerFactory",
        transactionManagerRef = "postgresTransactionManager"
)
public class PostgresConfig {

    @Value("${spring.jpa.hibernate.ddl-auto:validate}")
    private String ddlAuto = "validate";

    @Primary
    @Bean
    @ConfigurationProperties("spring.datasource.postgres")
    public DataSourceProperties postgresDataSourceProperties() {
        return new DataSourceProperties();
    }

    @Primary
    @Bean
    @ConfigurationProperties("spring.datasource.postgres.hikari")
    public DataSource postgresDataSource() {
        return postgresDataSourceProperties()
                .initializeDataSourceBuilder()
                .build();
    }

    @Primary
    @Bean
    public LocalContainerEntityManagerFactoryBean postgresEntityManagerFactory(
            EntityManagerFactoryBuilder builder,
            @Qualifier("postgresDataSource") DataSource dataSource) {
        Map<String, Object> properties = new HashMap<>();
        properties.put("hibernate.hbm2ddl.auto", ddlAuto);
        properties.put("hibernate.timezone.default_storage", "NORMALIZE_UTC");
        properties.put("hibernate.jdbc.time_zone", "UTC");

        return builder
                .dataSource(dataSource)
                .packages(
                        "com.thirdprd.payment.payment.entity",
                        "com.thirdprd.payment.order.entity",
                        "com.thirdprd.payment.merchant.entity",
                        "com.thirdprd.payment.refund.entity",
                        "com.thirdprd.payment.idempotency.entity",
                        "com.thirdprd.payment.provider.entity",
                        "com.thirdprd.payment.customer.entity",
                        "com.thirdprd.payment.webhook.entity",
                        "com.thirdprd.payment.user.entity",
                        "com.thirdprd.payment.audit.entity",
                        "com.thirdprd.payment.dispute.entity",
                        "com.thirdprd.payment.settlement.entity",
                        "com.thirdprd.payment.invoice.entity",
                        "com.thirdprd.payment.paymentlink.entity",
                        "com.thirdprd.payment.routing.entity",
                        "com.thirdprd.payment.ledger.entity",
                        "com.thirdprd.payment.outbox.entity"
                )
                .persistenceUnit("postgres")
                .properties(properties)
                .build();
    }

    @Primary
    @Bean
    public PlatformTransactionManager postgresTransactionManager(
            @Qualifier("postgresEntityManagerFactory") LocalContainerEntityManagerFactoryBean entityManagerFactory) {
        return new JpaTransactionManager(entityManagerFactory.getObject());
    }

    @Primary
    @Bean
    public TransactionTemplate transactionTemplate(
            @Qualifier("postgresTransactionManager") PlatformTransactionManager postgresTransactionManager) {
        return new TransactionTemplate(postgresTransactionManager);
    }
}
