package com.brlrlr.posbot;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
@EnableJpaRepositories(basePackages = {
        "com.brlrlr.posbot.pos.repository",
        "com.brlrlr.posbot.order.repository"
})
public class PosBotApplication {

    public static void main(String[] args) {
        SpringApplication.run(PosBotApplication.class, args);
    }
}
