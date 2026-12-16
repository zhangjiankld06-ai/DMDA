package com.example.equipment.archive;

import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

import static com.example.equipment.archive.ArchiveData.*;

@RestController
@RequestMapping("/api/archives")
@RequiredArgsConstructor
public class ArchiveController {
    private final ArchiveService service;

    public record Page(List<Device> items, boolean hasNext) {}

    @GetMapping
    public Page search(@RequestParam(defaultValue = "") String keyword, @RequestParam(defaultValue = "1") int page) {
        var result = service.search(keyword, page);
        return new Page(result.stream().limit(20).toList(), result.size() > 20);
    }

    @GetMapping("/{id}")
    public Detail detail(@PathVariable long id) {
        return service.detail(id);
    }

    @PostMapping("/{id}/reviews")
    public Review save(@PathVariable long id, @RequestBody Submission submission) {
        return service.save(id, submission);
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Map<String,String>> error(ResponseStatusException ex) {
        return ResponseEntity.status(ex.getStatusCode()).body(Map.of("message",
            ex.getStatusCode().value() == 403 ? "没有该设备的档案权限" : ex.getReason()));
    }
}
