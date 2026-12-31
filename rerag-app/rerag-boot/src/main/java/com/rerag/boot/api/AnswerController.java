package com.rerag.boot.api;

import jakarta.validation.Valid;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Non-streaming answer endpoint. All decision logic lives in {@link AnswerService}. */
@RestController
@RequestMapping(path = "/api/v1/answers", produces = MediaType.APPLICATION_JSON_VALUE)
public class AnswerController {

    private final AnswerService answerService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ManagedPipeline managed;

    public AnswerController(AnswerService answerService) {
        this.answerService = answerService;
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public AnswerResponse answer(
            @RequestHeader(name = "X-User-Id", required = false) String userId,
            @Valid @RequestBody AnswerRequest request) {
        AnswerResponse response = answerService.answer(userId, request);
        return managed == null ? response : managed.deliver(userId,request,response);
    }
}
