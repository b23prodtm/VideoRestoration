package fr.restoration;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Application principale - Restauration vidéo Super 8
 * 
 * Services:
 * - API REST /api/restore/* (upload, status, download)
 * - Frontend statique /index.html
 * - WebSocket pour progrès temps réel (optionnel)
 * 
 * Ports:
 * - 8080: API REST + Static files
 */
@SpringBootApplication
@EnableScheduling  // Pour batch nocturne + cleanup
public class VideoRestorationApplication {

    public static void main(String[] args) {
        SpringApplication.run(VideoRestorationApplication.class, args);
    }

    /**
     * Configuration CORS - Autoriser requêtes frontend
     */
    @Configuration
    public static class WebConfig implements WebMvcConfigurer {
        @Override
        public void addCorsMappings(CorsRegistry registry) {
            registry.addMapping("/api/**")
                .allowedOrigins("*")
                .allowedMethods("GET", "POST", "PUT", "DELETE", "OPTIONS")
                .allowedHeaders("*")
                .maxAge(3600);
        }
    }
}