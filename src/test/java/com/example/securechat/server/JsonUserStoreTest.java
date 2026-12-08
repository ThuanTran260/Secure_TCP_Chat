package com.example.securechat.server;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;

/** The default backend: the users.properties file. */
class JsonUserStoreTest extends UserStoreContract {
    @TempDir Path dir;
    private Path file;

    @BeforeEach
    void createEmptyFile() throws IOException {
        file = Files.createFile(dir.resolve("users.properties"));
    }

    @Override
    UserData data() {
        return new PropertiesUserData(file);
    }

    @Override
    void addUsers(String... names) throws IOException {
        for (String name : names) {
            Files.writeString(file, name + "=" + hash("Pass@123") + "\n",
                    StandardCharsets.UTF_8, StandardOpenOption.APPEND);
        }
    }

    @Override
    int storedRows() throws IOException {
        return Files.readAllLines(file, StandardCharsets.UTF_8).size();
    }
}
