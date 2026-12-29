package com.rerag.boot.meeting;

import com.rerag.boot.graph.GraphController;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@Profile("lab")
@RequestMapping("/api/v1/meeting/assets")
public class AssetController {
    public record Check(@NotNull @Pattern(regexp="[A-Z0-9-]{3,32}") String code, @Positive int version,
                        @Valid @NotNull GraphController.Preview image) {}
    private final AssetRegister register;
    private final GraphController parser;

    public AssetController(AssetRegister register, GraphController parser) {
        this.register = register;
        this.parser = parser;
    }

    @GetMapping
    public List<AssetRegister.Item> list(@RequestParam(defaultValue="false") boolean history) {
        return register.lookup(null,history);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void publish(@RequestHeader("X-User-Id") String actor, @Valid @RequestBody AssetRegister.Asset input) {
        register.publish(input, actor);
    }

    @PostMapping("/check")
    public AssetRegister.Review check(@RequestHeader("X-User-Id") String actor, @Valid @RequestBody Check request) {
        // Parse outside the write transaction. Recheck the exact revision while holding the DB lock.
        var chunks = parser.preview(request.image());
        if (chunks.size()!=1 || !chunks.getFirst().sourceAnchor().contains("@ocr-")) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Expected one scanned record");
        }
        var scan = chunks.getFirst();
        return register.review(actor, request.code(),request.version(),scan.text(),scan.sourceAnchor());
    }
}
