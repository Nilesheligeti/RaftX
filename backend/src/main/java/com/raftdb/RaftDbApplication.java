package com.raftdb;

import com.raftdb.config.NodeProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication
@EnableConfigurationProperties(NodeProperties.class)
public class RaftDbApplication {

    public static void main(String[] args) {
        SpringApplication.run(RaftDbApplication.class, args);
    }
}
