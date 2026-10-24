package com.agentprobe.tools.sql;

import java.util.List;
import java.util.stream.Collectors;

public record IndexSpec(String table, String indexName, boolean unique, List<String> columns) {

    public String sandboxDdl(String sandboxDatabase) {
        String cols = columns.stream()
                .map(c -> "`" + c + "`")
                .collect(Collectors.joining(", "));
        return "ALTER TABLE `" + sandboxDatabase + "`.`" + table + "` ADD "
                + (unique ? "UNIQUE " : "")
                + "INDEX `" + indexName + "` (" + cols + ")";
    }

    public String displayDdl() {
        String cols = columns.stream()
                .map(c -> "`" + c + "`")
                .collect(Collectors.joining(", "));
        return "CREATE " + (unique ? "UNIQUE " : "") + "INDEX `" + indexName + "` ON `"
                + table + "` (" + cols + ")";
    }
}
