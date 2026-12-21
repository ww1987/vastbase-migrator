<template>
  <el-container class="layout">
    <el-aside width="200px" class="aside">
      <div class="brand">Vastbase 迁移工作台</div>
      <el-menu router :default-active="$route.path">
        <el-menu-item index="/">首页</el-menu-item>
        <el-menu-item index="/connections">连接管理</el-menu-item>
        <el-menu-item index="/compare">比对任务</el-menu-item>
        <el-menu-item index="/ddl">DDL 补建</el-menu-item>
        <el-menu-item index="/migrate">数据迁移</el-menu-item>
        <el-menu-item index="/verify">一致性校验</el-menu-item>
        <el-menu-item index="/reports">报告中心</el-menu-item>
      </el-menu>
    </el-aside>
    <el-main>
      <router-view />
    </el-main>
  </el-container>
</template>

<script setup>
</script>

<style>
html, body, #app { height: 100%; margin: 0; }
.layout { height: 100%; }
.aside { border-right: 1px solid #e4e7ed; }
.brand { padding: 16px; font-weight: bold; color: #409eff; }
</style>
