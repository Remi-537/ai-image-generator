package com.kk.aiimagegeneratorbackend;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class AiImageGeneratorBackendApplication {

    public static void main(String[] args) {
        SpringApplication.run(AiImageGeneratorBackendApplication.class, args);
    }

}
