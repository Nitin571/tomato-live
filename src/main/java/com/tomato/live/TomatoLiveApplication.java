package com.tomato.live;

import java.net.URI;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
public class TomatoLiveApplication {

    public static void main(String[] args) {
        // Neon also offers a direct address; a normal connection pool like ours should use that one.
        String direct = System.getenv("DATABASE_URL_UNPOOLED");
        useHostedDatabaseUrl(direct == null || direct.isBlank() ? System.getenv("DATABASE_URL") : direct);
        SpringApplication.run(TomatoLiveApplication.class, args);
    }

    /** Hosts such as Render, Railway and Neon give "postgres://user:pass@host/db". JDBC needs another shape. */
    static void useHostedDatabaseUrl(String url) {
        if (url == null || !url.startsWith("postgres")) return;
        URI uri = URI.create(url);
        String[] login = uri.getRawUserInfo().split(":", 2);
        String port = uri.getPort() > 0 ? ":" + uri.getPort() : "";
        // Of the URL options only sslmode means the same to the Java driver.
        String query = uri.getRawQuery() == null ? "" : java.util.Arrays.stream(uri.getRawQuery().split("&"))
                .filter(p -> p.startsWith("sslmode=")).findFirst().map(p -> "?" + p).orElse("");
        System.setProperty("spring.datasource.url", "jdbc:postgresql://" + uri.getHost() + port + uri.getPath() + query);
        System.setProperty("spring.datasource.username", decode(login[0]));
        System.setProperty("spring.datasource.password", login.length > 1 ? decode(login[1]) : "");
    }

    private static String decode(String s) {
        return java.net.URLDecoder.decode(s.replace("+", "%2B"), java.nio.charset.StandardCharsets.UTF_8);
    }
}
