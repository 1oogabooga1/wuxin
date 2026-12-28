package dev.wuxin.mcp.config;

import liquibase.exception.LiquibaseException;
import liquibase.integration.spring.SpringLiquibase;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.jdbc.core.simple.JdbcClient;

import javax.sql.DataSource;

/** Separate the read-only server connection settings from the migration command. */
public final class CourseDatabase {
    private CourseDatabase() { }

    public static JdbcClient readOnlyClient() {
        var db = fromEnvironment();
        db.setReadOnly(true);
        return JdbcClient.create(db);
    }

    public static void migrate() throws LiquibaseException {
        migrate(fromEnvironment());
    }

    private static PGSimpleDataSource fromEnvironment() {
        var db = new PGSimpleDataSource();
        String url = System.getenv("WUXIN_DB_URL");
        if (url == null || !url.startsWith("jdbc:postgresql:")) {
            throw new IllegalArgumentException("Set WUXIN_DB_URL to a PostgreSQL JDBC URL");
        }
        db.setURL(url);
        db.setUser(System.getenv("WUXIN_DB_USER"));
        db.setPassword(System.getenv("WUXIN_DB_PASSWORD"));
        db.setReadOnlyMode("always");
        db.setConnectTimeout(5);
        db.setSocketTimeout(10);
        return db;
    }

    /** Run separately with a migration role. The MCP process needs only SELECT. */
    public static void migrate(DataSource db) throws LiquibaseException {
        var migration = new SpringLiquibase();
        migration.setDataSource(db);
        migration.setChangeLog("classpath:db/course.sql");
        migration.afterPropertiesSet();
    }
}
