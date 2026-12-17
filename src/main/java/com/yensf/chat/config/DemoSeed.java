package com.yensf.chat.config;

import com.yensf.chat.domain.AppUser;
import com.yensf.chat.repository.UserRepository;
import com.yensf.chat.service.ChatService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.password.PasswordEncoder;

/** Demo accounts, only when DEMO_SEED_ENABLED=true (Docker Compose local run). */
@Configuration
public class DemoSeed {
    @Bean
    CommandLineRunner seed(UserRepository users, ChatService chat, PasswordEncoder encoder,
                           @Value("${app.demo-seed.enabled:false}") boolean enabled) {
        return args -> {
            if (!enabled || users.existsByUsernameIgnoreCase("demo")) return;
            AppUser demo = users.save(new AppUser("demo", "demo@example.com",
                    encoder.encode("demo1234"), "Demo"));
            AppUser alice = users.save(new AppUser("alice", "alice@example.com",
                    encoder.encode("alice1234"), "Alice"));
            AppUser bob = users.save(new AppUser("bob", "bob@example.com",
                    encoder.encode("bob1234"), "Bob"));
            var room = chat.createGroup(demo, "專案討論", java.util.List.of(alice.getId(), bob.getId()));
            chat.send(alice, room.id(), "大家好，這是即時聊天範例聊天室");
            chat.send(bob, room.id(), "開兩個瀏覽器用 demo / alice 登入就能互傳訊息");
        };
    }
}
