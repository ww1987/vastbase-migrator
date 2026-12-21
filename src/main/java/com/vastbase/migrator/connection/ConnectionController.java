package com.vastbase.migrator.connection;

import com.vastbase.migrator.common.ApiResponse;
import com.vastbase.migrator.model.DbConnection;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/connections")
public class ConnectionController {

    private final ConnectionService service;

    public ConnectionController(ConnectionService service) {
        this.service = service;
    }

    public static class ConnectionRequest {
        private String name;
        private String role;
        private String host;
        private Integer port;
        private String database;
        private String schema;
        private String username;
        private String password;

        public DbConnection toModel() {
            DbConnection c = new DbConnection();
            c.setName(name);
            c.setRole(role);
            c.setHost(host);
            c.setPort(port);
            c.setDatabase(database);
            c.setSchema(schema == null || schema.isBlank() ? "public" : schema);
            c.setUsername(username);
            return c;
        }

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }

        public String getRole() {
            return role;
        }

        public void setRole(String role) {
            this.role = role;
        }

        public String getHost() {
            return host;
        }

        public void setHost(String host) {
            this.host = host;
        }

        public Integer getPort() {
            return port;
        }

        public void setPort(Integer port) {
            this.port = port;
        }

        public String getDatabase() {
            return database;
        }

        public void setDatabase(String database) {
            this.database = database;
        }

        public String getSchema() {
            return schema;
        }

        public void setSchema(String schema) {
            this.schema = schema;
        }

        public String getUsername() {
            return username;
        }

        public void setUsername(String username) {
            this.username = username;
        }

        public String getPassword() {
            return password;
        }

        public void setPassword(String password) {
            this.password = password;
        }
    }

    @GetMapping
    public ApiResponse<List<DbConnectionView>> list() {
        return ApiResponse.ok(service.list().stream().map(DbConnectionView::from).toList());
    }

    @PostMapping
    public ApiResponse<DbConnectionView> create(@RequestBody ConnectionRequest req) {
        long id = service.create(req.toModel(), req.getPassword());
        return ApiResponse.ok(DbConnectionView.from(service.get(id)));
    }

    @PutMapping("/{id}")
    public ApiResponse<Void> update(@PathVariable long id, @RequestBody ConnectionRequest req) {
        service.update(id, req.toModel(), req.getPassword());
        return ApiResponse.ok();
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable long id) {
        service.delete(id);
        return ApiResponse.ok();
    }

    /** 连通性测试（请求体为未保存的连接信息，保存前也可测试） */
    @PostMapping("/test")
    public ApiResponse<ConnectionService.TestResult> test(@RequestBody ConnectionRequest req) {
        DbConnection c = req.toModel();
        ConnectionService.validateUsername(c.getUsername());
        ConnectionService.validateJdbcParams(c.getHost(), c.getPort(), c.getDatabase());
        String url = ConnectionService.buildJdbcUrl(c.getHost(), c.getPort(), c.getDatabase());
        return ApiResponse.ok(service.testConnection(url, c.getUsername(), req.getPassword()));
    }

    /** 对已保存连接的连通性测试（服务端解密已存密码） */
    @PostMapping("/{id}/test")
    public ApiResponse<ConnectionService.TestResult> testSaved(@PathVariable long id) {
        return ApiResponse.ok(service.testSaved(id));
    }
}
