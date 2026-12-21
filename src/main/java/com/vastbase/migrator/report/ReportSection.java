package com.vastbase.migrator.report;

public class ReportSection {

    private final String title;
    private final String tableHtml;

    public ReportSection(String title, String tableHtml) {
        this.title = title;
        this.tableHtml = tableHtml;
    }

    public String getTitle() {
        return title;
    }

    public String getTableHtml() {
        return tableHtml;
    }
}
