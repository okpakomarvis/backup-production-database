package org.backupdb;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class BackupDbApplication {

    public static void main(String[] args) {
        SpringApplication.run(BackupDbApplication.class, args);
    }

}
