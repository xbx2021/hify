package com.hify.knowledge.config;

import com.hify.knowledge.store.VectorStoreCondition;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.jdbc.DataSourceProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;

/**
 * 双数据源配置（仅在 spring.pgvector.host 配置时生效）：
 * 1) 主库 MySQL（@Primary）——供 MyBatis-Plus 的所有 Mapper 使用；
 * 2) pgvector PostgreSQL——仅供本类的 pgJdbcTemplate 使用。
 *
 * 必须显式声明主库：一旦本类注册了 DataSource 类型的 Bean，Spring Boot 的
 * DataSourceAutoConfiguration 会因 @ConditionalOnMissingBean(DataSource) 而跳过，
 * 若不手动补上主库，MyBatis 会误用 PG 数据源，导致查询 provider 等主库表时报
 * 「关系 xxx 不存在」。未配置 PG host 时本类不加载，主库仍由自动配置创建。
 */
@Configuration
@Conditional(VectorStoreCondition.OnPgVector.class)
public class PgVectorDataSourceConfig {

    /** 主库 MySQL，必须 @Primary，保证 MyBatis-Plus 注入到它而不是 pgDataSource */
    @Bean
    @Primary
    public DataSource primaryDataSource(DataSourceProperties properties) {
        return properties.initializeDataSourceBuilder().type(HikariDataSource.class).build();
    }

    @Value("${spring.pgvector.host}")
    private String host;

    @Value("${spring.pgvector.port:5432}")
    private int port;

    @Value("${spring.pgvector.database:hify}")
    private String database;

    @Value("${spring.pgvector.username:}")
    private String username;

    @Value("${spring.pgvector.password:}")
    private String password;

    @Bean("pgDataSource")
    public DataSource pgDataSource() {
        HikariConfig cfg = new HikariConfig();
        cfg.setJdbcUrl(String.format("jdbc:postgresql://%s:%d/%s", host, port, database));
        cfg.setUsername(username);
        cfg.setPassword(password);
        cfg.setDriverClassName("org.postgresql.Driver");
        cfg.setMaximumPoolSize(10);
        cfg.setPoolName("pgvector-pool");
        cfg.setConnectionTestQuery("SELECT 1");
        return new HikariDataSource(cfg);
    }

    @Bean("pgJdbcTemplate")
    public JdbcTemplate pgJdbcTemplate() {
        return new JdbcTemplate(pgDataSource());
    }
}
