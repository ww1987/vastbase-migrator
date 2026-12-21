package com.vastbase.migrator.tui;

import com.vastbase.migrator.verify.VerifyService;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** 发起一致性校验表单。 */
public class VerifyCreateScreen extends FormScreen {

    private final long migrateTaskId;

    public VerifyCreateScreen(long migrateTaskId) {
        super("发起一致性校验 - 迁移任务 #" + migrateTaskId, buildModel(), null);
        this.migrateTaskId = migrateTaskId;
    }

    private static FormModel buildModel() {
        return new FormModel()
                .add(FormField.text("checksumTables", "checksum 表（逗号分隔，可留空）", ""))
                .add(FormField.doubleField("sampleRatio", "抽样比例", "0.1", 0.01, 1.0).required())
                .add(FormField.intField("shardCount", "分片数", "8", 1, 64).required())
                .add(FormField.intField("topN", "TopN 大表", "5", 1, 100).required());
    }

    @Override
    protected void onSubmit(FormModel m, Consumer<String> errorSink) {
        List<String> tables = new ArrayList<>();
        String raw = m.value("checksumTables");
        if (raw != null) {
            Arrays.stream(raw.split(",")).map(String::trim).filter(s -> !s.isEmpty()).forEach(tables::add);
        }
        VerifyService.CreateRequest req = new VerifyService.CreateRequest();
        req.setMigrateTaskId(migrateTaskId);
        req.setChecksumTables(tables);
        req.setSampleRatio(m.getDouble("sampleRatio"));
        req.setShardCount(m.getInt("shardCount"));
        req.setTopN(m.getInt("topN"));
        app.runBackground(this, "提交校验任务", () -> app.bean(VerifyService.class).create(req),
                res -> {
                    Map<String, Long> map = res;
                    long verifyTaskId = map.get("verifyTaskId");
                    app.pop();
                    app.toast("校验任务已提交：校验任务 #" + verifyTaskId + "，全局任务 #" + map.get("taskId"));
                    app.push(new VerifyDetailScreen(verifyTaskId));
                },
                t -> errorSink.accept(TuiApp.userMessage(t)));
    }
}
