package com.example.sync.web;

import java.net.URI;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 控制台入口：/console 重定向到静态页。
 * <p>Spring Boot 的欢迎页只对根路径 {@code /} 生效，子目录的 index.html 需要显式跳转。
 */
@RestController
public class ConsoleController {

    @GetMapping({"/console", "/console/"})
    public ResponseEntity<Void> console() {
        return ResponseEntity.status(HttpStatus.FOUND)
                .location(URI.create("/console/index.html"))
                .build();
    }
}
