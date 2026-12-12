package org.javaup.controller;

import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.javaup.dto.PerfUserPoolResult;
import org.javaup.dto.Result;
import org.javaup.service.IPerfUserPoolService;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Slf4j
@RestController
@Profile("perf")
@RequestMapping("/perf/users")
public class PerfUserPoolController {

    @Resource
    private IPerfUserPoolService perfUserPoolService;

    @PostMapping("/prepare")
    public Result<PerfUserPoolResult> prepare(
            @RequestParam(value = "count", defaultValue = "1000") int count,
            @RequestParam(value = "startIndex", defaultValue = "1") int startIndex,
            @RequestParam(value = "phonePrefix", defaultValue = "1998") String phonePrefix,
            @RequestParam(value = "level", defaultValue = "1") int level,
            @RequestParam(value = "outputFile", defaultValue = "perf-data/users.csv") String outputFile) {
        try {
            return Result.ok(perfUserPoolService.prepare(
                    count,
                    startIndex,
                    phonePrefix,
                    level,
                    outputFile
            ));
        } catch (Exception e) {
            log.error("准备性能测试用户失败", e);
            return Result.fail(e.getMessage());
        }
    }
}
