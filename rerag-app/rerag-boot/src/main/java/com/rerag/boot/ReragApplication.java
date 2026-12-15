package com.rerag.boot;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication(scanBasePackages = "com.rerag")
public class ReragApplication {

    public static void main(String[] args) {
        SpringApplication.run(ReragApplication.class, args);
    }
}
