package org.javaup.dto;

import lombok.AllArgsConstructor;
import lombok.Data;

@Data
@AllArgsConstructor
public class PerfUserPoolResult {

    private int requested;

    private int created;

    private int reused;

    private int exported;

    private String outputFile;

    private long tokenTtlSeconds;
}
