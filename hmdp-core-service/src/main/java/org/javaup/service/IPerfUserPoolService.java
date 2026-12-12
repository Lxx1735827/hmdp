package org.javaup.service;

import org.javaup.dto.PerfUserPoolResult;

public interface IPerfUserPoolService {

    PerfUserPoolResult prepare(int count, int startIndex, String phonePrefix, int level, String outputFile);
}
