package com.vastbase.migrator.infra.tool;

import com.vastbase.migrator.common.ApiResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/tools")
public class ToolCheckController {

    private final ToolCheckService service;
    private final ToolSettingsService settingsService;

    public ToolCheckController(ToolCheckService service, ToolSettingsService settingsService) {
        this.service = service;
        this.settingsService = settingsService;
    }

    /** 在部署机上验证 vb_dump / vb_restore 是否可用（定位 + --version 执行校验） */
    @GetMapping("/check")
    public ApiResponse<ToolCheckService.CheckResponse> check() {
        return ApiResponse.ok(service.checkAll());
    }

    /** 保存数据库部署路径（GAUSSHOME），自动拼接 bin/vb_dump、bin/vb_restore 后立即验证 */
    @org.springframework.web.bind.annotation.PutMapping("/home")
    public ApiResponse<ToolCheckService.CheckResponse> saveHome(
            @org.springframework.web.bind.annotation.RequestBody HomeRequest req) {
        settingsService.save(req.getVastbaseHome());
        return ApiResponse.ok(service.checkAll());
    }

    public static class HomeRequest {
        private String vastbaseHome;

        public String getVastbaseHome() {
            return vastbaseHome;
        }

        public void setVastbaseHome(String vastbaseHome) {
            this.vastbaseHome = vastbaseHome;
        }
    }
}
