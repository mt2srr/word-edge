package cn.wordedge.app;

import java.util.Map;

// Short sentences written for this app. The expected form can differ from the headword.
final class Examples {
    record Question(String prompt, String answer, String clue) {}

    private static final Map<String, Question> ITEMS = Map.ofEntries(
            Map.entry("retain", new Question("The report will ___ its original title.", "retain", "保留")),
            Map.entry("sustain", new Question("The team ___ its pace through the final mile.", "sustained", "持续维持，过去式")),
            Map.entry("resilient", new Question("The seedlings proved ___ after the frost.", "resilient", "有恢复力的")),
            Map.entry("state", new Question("Please ___ your reason in one sentence.", "state", "陈述")),
            Map.entry("part", new Question("Each ___ fits into the wooden frame.", "part", "零件")),
            Map.entry("place", new Question("Please ___ the key next to the door.", "place", "放置")),
            Map.entry("company", new Question("Her ___ builds tools for local farms.", "company", "公司")),
            Map.entry("maintain", new Question("The caretaker ___ the garden every week.", "maintains", "维护，第三人称单数")),
            Map.entry("hello", new Question("She said ___ to the new neighbor.", "hello", "你好")),
            Map.entry("develop", new Question("The children ___ a new game last week.", "developed", "开发，过去式")),
            Map.entry("important", new Question("An ___ letter arrived in the morning.", "important", "重要的")),
            Map.entry("provide", new Question("The shelter ___ clean blankets every night.", "provides", "提供，第三人称单数")));

    private Examples() {}

    static Question find(String key) {
        return ITEMS.get(key);
    }

    static String mnemonic(String key) {
        return switch (key) {
            case "retain" -> "记住 retain the title 这个搭配，想象修改报告后仍保留原来的标题。";
            case "sustain" -> "用 sustain the pace 来记，跑步时持续保持配速。";
            case "resilient" -> "想象一株受霜冻后仍能恢复的幼苗，对应 resilient 的含义。";
            default -> "";
        };
    }
}
