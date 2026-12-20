package com.aiops.memory;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UserProfileExtractorTest {

    @Test
    void parse_readsPlainArray() {
        assertEquals(List.of("主要管理电商系统", "回答偏好简短"),
            UserProfileExtractor.parse("[\"主要管理电商系统\",\"回答偏好简短\"]"));
    }

    @Test
    void parse_toleratesSurroundingText() {
        assertEquals(List.of("习惯用 systemctl"),
            UserProfileExtractor.parse("提取结果如下：\n[\"习惯用 systemctl\"]\n以上。"));
    }

    @Test
    void parse_capsAtThree() {
        List<String> out = UserProfileExtractor.parse("[\"a\",\"b\",\"c\",\"d\"]");
        assertEquals(3, out.size());
    }

    @Test
    void parse_returnsEmptyOnGarbage() {
        assertTrue(UserProfileExtractor.parse("没有可提取的").isEmpty());
        assertTrue(UserProfileExtractor.parse(null).isEmpty());
        assertTrue(UserProfileExtractor.parse("[]").isEmpty());
    }
}
