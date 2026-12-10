package dev.princeraj.springxray;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class SpringXrayApplication {

    public static void main(String[] args) {
        SpringApplication.run(SpringXrayApplication.class, args);
    }
}
