package com.assistant.pipeline;

import com.assistant.common.ApiException;
import com.assistant.pipeline.AskDtos.AskRequest;
import com.assistant.pipeline.AskDtos.AskResponse;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Public question endpoint used by the embed widget and the standalone assistant page.
 * No login: the assistant token in the body identifies the organization.
 */
@RestController
@RequestMapping("/api/ask")
public class AskController {

    private final AskPipelineService pipeline;

    public AskController(AskPipelineService pipeline) {
        this.pipeline = pipeline;
    }

    @PostMapping
    public AskResponse ask(@RequestBody AskRequest request) {
        if (request == null) {
            throw ApiException.badRequest("MALFORMED_REQUEST", "Request body is missing.");
        }
        return pipeline.process(request.assistantToken(), request.question(), request.history());
    }
}
