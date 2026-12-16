package com.rerag.boot;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;

@SpringBootApplication(scanBasePackages = "com.rerag",
        exclude = DataSourceAutoConfiguration.class)
public class ReragApplication {

    public static void main(String[] args) {
        SpringApplication.run(ReragApplication.class, args);
    }
}
