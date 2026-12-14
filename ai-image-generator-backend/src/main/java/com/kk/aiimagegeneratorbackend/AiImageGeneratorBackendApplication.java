package com.kk.aiimagegeneratorbackend;

import java.io.Console;
import java.util.Arrays;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.scheduling.annotation.EnableScheduling;

import com.kk.aiimagegeneratorbackend.service.EmployeeService;

@SpringBootApplication
@EnableScheduling
public class AiImageGeneratorBackendApplication {

    public static void main(String[] args) {
        if (Arrays.asList(args).contains("--init-admin")) {
            initializeAdministrator(args);
        } else {
            SpringApplication.run(AiImageGeneratorBackendApplication.class, args);
        }
    }

    private static void initializeAdministrator(String[] args) {
        Console terminal = System.console();
        if (terminal == null) {
            throw new IllegalStateException("请在交互式终端初始化管理员");
        }
        String username = terminal.readLine("管理员账号：");
        char[] password = terminal.readPassword("管理员密码：");
        if (username == null || password == null) {
            throw new IllegalStateException("管理员账号和密码均为必填");
        }
        try (var context = new SpringApplicationBuilder(AiImageGeneratorBackendApplication.class)
                .web(WebApplicationType.NONE).run(args)) {
            context.getBean(EmployeeService.class).initializeAdministrator(username, password);
            terminal.printf("管理员已创建。%n");
        } finally {
            Arrays.fill(password, '\0');
        }
    }
}
