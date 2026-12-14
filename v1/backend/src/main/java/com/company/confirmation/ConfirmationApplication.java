package com.company.confirmation;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@org.springframework.scheduling.annotation.EnableScheduling
@SpringBootApplication
public class ConfirmationApplication {
    public static void main(String[] args) {
        SpringApplication.run(ConfirmationApplication.class, args);
    }
}
