package kr.civicatlas;

import javax.sql.DataSource;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.servlet.ModelAndView;

@SpringBootApplication
@Controller
public class Atlas {
    public static void main(String[] args) {
        SpringApplication.run(Atlas.class, args);
    }

    @Bean
    @ConditionalOnProperty(name = "atlas.samples", havingValue = "true", matchIfMissing = true)
    ApplicationRunner seedSamples(DataSource database) {
        return args -> new ResourceDatabasePopulator(new ClassPathResource("samples.sql")).execute(database);
    }

    @GetMapping("/")
    ModelAndView desk() {
        return new ModelAndView("desk", "district", "서울 도심");
    }
}
