/**
 * Web infrastructure shared by every module (LLD §2.2, §10, §11.1): Problem Details (RFC 9457)
 * mapping and writing, trace ids, and the {@link com.weddingflow.platform.web.ProblemTypes}
 * annotation for the OpenAPI contract. Exposed as the named interface {@code platform::web}:
 * without it, Spring Modulith treats the sub-package as internal to {@code platform}.
 */
@NamedInterface("web")
package com.weddingflow.platform.web;

import org.springframework.modulith.NamedInterface;
