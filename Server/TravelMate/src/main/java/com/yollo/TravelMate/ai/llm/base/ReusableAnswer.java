package com.yollo.TravelMate.ai.llm.base;

import java.util.Optional;

/** 똑같이 물었을 때 받아 둔 LLM 답의 원문. 꺼낸 답도 새로 받은 답처럼 형식을 확인하고 써야 한다. */
public interface ReusableAnswer {

    ReusableAnswer NONE = new ReusableAnswer() {
        @Override
        public Optional<String> find() {
            return Optional.empty();
        }

        @Override
        public void save(String content) {
        }
    };

    Optional<String> find();

    /** 형식을 확인한 답만 넣는다. */
    void save(String content);
}
