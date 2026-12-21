package com.tomato.eval;

import com.tomato.common.ApiException;
import com.tomato.config.AppProperties;
import com.tomato.eval.EvalDtos.EvalActorsRequest;
import com.tomato.eval.EvalDtos.EvalActorsResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/eval")
@Tag(name = "Eval Hooks")
public class EvalController {

    private final EvalService evalService;
    private final AppProperties properties;

    public EvalController(EvalService evalService, AppProperties properties) {
        this.evalService = evalService;
        this.properties = properties;
    }

    @PostMapping("/actors")
    @Operation(summary = "Seed eval actors (riders, restaurants, customers) when ENABLE_EVAL_HOOKS=true")
    public EvalActorsResponse createActors(@Valid @RequestBody EvalActorsRequest request) {
        if (!properties.eval().enabled()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "EVAL_HOOKS_DISABLED", "Eval hooks are disabled");
        }
        return evalService.createActors(request);
    }
}
