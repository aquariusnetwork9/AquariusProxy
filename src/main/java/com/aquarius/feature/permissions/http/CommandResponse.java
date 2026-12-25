package com.aquarius.feature.permissions.http;

import java.util.List;

public record CommandResponse(
    String embed,
    String embedComponent,
    List<String> multiLineOutput
) {}
