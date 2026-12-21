package com.vastbase.migrator.controller;

import com.vastbase.migrator.common.ApiResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;

@RestController
@RequestMapping("/api")
public class PingController {

    @GetMapping("/ping")
    public ApiResponse<PingData> ping() {
        return ApiResponse.ok(new PingData("pong", LocalDateTime.now().toString()));
    }

    public record PingData(String status, String time) {
    }
}
