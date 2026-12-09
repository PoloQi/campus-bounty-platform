package com.campus.bounty.assistant;

import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 知识库加载器：启动时一次性把 {@code classpath*:assistant/knowledge/NN-*.md} 读进内存。
 *
 * <p>不做 RAG、不做向量库：全部规则加起来只有一万字左右，一次全量注入比检索更可靠——
 * 检索不到的那一条，模型就会自己编。按文件名排序拼接，编号即章节顺序。
 *
 * <p>{@code SOURCES.md} 刻意不匹配 {@code ^\d{2}-.*\.md$}：它是维护者的对照表，
 * 里面有代码路径和「旧值」，注进 Prompt 只会诱导模型把旧值说出口。
 */
@Slf4j
@Component
public class AssistantKnowledgeBase {
    static final String LOCATION_PATTERN = "classpath*:assistant/knowledge/*.md";
    private static final Pattern INCLUDED = Pattern.compile("^\\d{2}-.*\\.md$");

    private final String text;
    private final int fileCount;

    public AssistantKnowledgeBase() {
        this(loadResources());
    }

    /** 测试用：直接给一段文本，免去 classpath 布局依赖 */
    AssistantKnowledgeBase(String text) {
        String value = text == null ? "" : text.strip();
        this.text = value;
        this.fileCount = value.isEmpty() ? 0 : 1;
    }

    private AssistantKnowledgeBase(List<Resource> resources) {
        List<String> sections = new ArrayList<>();
        for (Resource resource : resources) {
            String name = resource.getFilename();
            if (name == null || !INCLUDED.matcher(name).matches()) {
                continue;
            }
            try {
                String content = resource.getContentAsString(StandardCharsets.UTF_8).strip();
                if (!content.isEmpty()) {
                    sections.add(content);
                }
            } catch (IOException e) {
                // 单个文件读不出来不该让整个助手起不来：少一个主题，比启动失败好
                log.warn("助手知识库文件读取失败：{}", name, e);
            }
        }
        this.fileCount = sections.size();
        this.text = String.join("\n\n---\n\n", sections);
        if (fileCount == 0) {
            log.warn("助手知识库为空（{} 未匹配到任何 NN-*.md），助手将不可用", LOCATION_PATTERN);
        } else {
            log.info("助手知识库已加载 {} 个文件，共 {} 字", fileCount, text.length());
        }
    }

    private static List<Resource> loadResources() {
        try {
            Resource[] found = new PathMatchingResourcePatternResolver().getResources(LOCATION_PATTERN);
            List<Resource> sorted = new ArrayList<>(List.of(found));
            sorted.sort(Comparator.comparing((Resource resource) -> String.valueOf(resource.getFilename())));
            return sorted;
        } catch (IOException e) {
            log.warn("助手知识库目录扫描失败", e);
            return List.of();
        }
    }

    public boolean loaded() {
        return fileCount > 0 && !text.isBlank();
    }

    public String text() {
        return text;
    }

    public int fileCount() {
        return fileCount;
    }
}
