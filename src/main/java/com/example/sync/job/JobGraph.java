package com.example.sync.job;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 表链拓扑排序：启动时校验依赖并算出执行顺序。
 * 同层节点保持注入顺序，执行顺序稳定可预期。
 */
public final class JobGraph {

    private JobGraph() {
    }

    public static List<TableSyncJob> sort(List<TableSyncJob> jobs) {
        Map<String, TableSyncJob> byId = new LinkedHashMap<String, TableSyncJob>();
        for (TableSyncJob job : jobs) {
            TableSyncJob previous = byId.put(job.id(), job);
            if (previous != null) {
                throw new IllegalStateException("job id 重复: " + job.id());
            }
        }

        Map<String, Integer> indegree = new LinkedHashMap<String, Integer>();
        for (TableSyncJob job : jobs) {
            indegree.put(job.id(), Integer.valueOf(0));
        }
        Map<String, List<String>> dependents = new HashMap<String, List<String>>();

        for (TableSyncJob job : jobs) {
            for (String dep : job.dependsOn()) {
                TableSyncJob parent = byId.get(dep);
                if (parent == null) {
                    throw new IllegalStateException("job " + job.id() + " 依赖不存在的 id: " + dep);
                }
                if (!parent.sourceName().equals(job.sourceName())) {
                    throw new IllegalStateException("不支持跨源依赖: " + job.id() + " -> " + dep);
                }
                List<String> list = dependents.get(dep);
                if (list == null) {
                    list = new ArrayList<String>();
                    dependents.put(dep, list);
                }
                list.add(job.id());
                indegree.put(job.id(), Integer.valueOf(indegree.get(job.id()).intValue() + 1));
            }
        }

        Deque<String> ready = new ArrayDeque<String>();
        for (Map.Entry<String, Integer> e : indegree.entrySet()) {
            if (e.getValue().intValue() == 0) {
                ready.add(e.getKey());
            }
        }

        List<TableSyncJob> ordered = new ArrayList<TableSyncJob>(jobs.size());
        while (!ready.isEmpty()) {
            String id = ready.poll();
            ordered.add(byId.get(id));
            List<String> children = dependents.get(id);
            if (children == null) {
                continue;
            }
            for (String child : children) {
                int left = indegree.get(child).intValue() - 1;
                indegree.put(child, Integer.valueOf(left));
                if (left == 0) {
                    ready.add(child);
                }
            }
        }

        if (ordered.size() != jobs.size()) {
            List<String> cycle = new ArrayList<String>();
            for (Map.Entry<String, Integer> e : indegree.entrySet()) {
                if (e.getValue().intValue() > 0) {
                    cycle.add(e.getKey());
                }
            }
            throw new IllegalStateException("job 依赖存在循环: " + cycle);
        }
        return ordered;
    }

    /** 便于日志展示：a -> b -> c 这种按层展开 */
    public static String describe(List<TableSyncJob> ordered) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < ordered.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            TableSyncJob job = ordered.get(i);
            sb.append(job.id());
            if (!job.dependsOn().isEmpty()) {
                sb.append("(依赖").append(job.dependsOn()).append(')');
            }
        }
        return sb.toString();
    }

    static List<String> emptyIfNull(List<String> in) {
        return in == null ? Collections.<String>emptyList() : in;
    }
}
