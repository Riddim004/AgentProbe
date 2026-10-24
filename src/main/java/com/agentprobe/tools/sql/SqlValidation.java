package com.agentprobe.tools.sql;

import java.util.List;
import java.util.Set;

public record SqlValidation(Set<String> tables, Set<String> functions) {

    public List<String> sortedTables() {
        return tables.stream().sorted().toList();
    }
}
