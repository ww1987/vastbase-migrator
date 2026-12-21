package com.vastbase.migrator.connection;

import com.vastbase.migrator.model.DbConnection;

/** 连接列表视图：密码不回显，仅 hasPassword 标志 */
public class DbConnectionView {

    private Long id;
    private String name;
    private String role;
    private String host;
    private Integer port;
    private String database;
    private String schema;
    private String username;
    private boolean hasPassword;
    private java.time.LocalDateTime createdAt;
    private java.time.LocalDateTime updatedAt;

    public static DbConnectionView from(DbConnection c) {
        DbConnectionView v = new DbConnectionView();
        v.setId(c.getId());
        v.setName(c.getName());
        v.setRole(c.getRole());
        v.setHost(c.getHost());
        v.setPort(c.getPort());
        v.setDatabase(c.getDatabase());
        v.setSchema(c.getSchema());
        v.setUsername(c.getUsername());
        v.setHasPassword(c.getPasswordCipher() != null && !c.getPasswordCipher().isEmpty());
        v.setCreatedAt(c.getCreatedAt());
        v.setUpdatedAt(c.getUpdatedAt());
        return v;
    }

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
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

    public boolean isHasPassword() {
        return hasPassword;
    }

    public void setHasPassword(boolean hasPassword) {
        this.hasPassword = hasPassword;
    }

    public java.time.LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(java.time.LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }

    public java.time.LocalDateTime getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(java.time.LocalDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }
}
