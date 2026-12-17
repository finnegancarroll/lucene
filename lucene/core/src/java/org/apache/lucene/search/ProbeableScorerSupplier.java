/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.apache.lucene.search;

import java.io.IOException;

/**
 * Package-private extension point for {@link ScorerSupplier}s that can say, without building a
 * scorer, that they are known to match no documents in their segment. Unlike an empty-looking cost,
 * this is only ever consulted by {@link BooleanWeight}, so the public {@link ScorerSupplier}
 * contract is unchanged: a supplier that returns {@code false} or does not extend this class is
 * simply used as before.
 */
abstract class ProbeableScorerSupplier extends ScorerSupplier {

  /**
   * Returns true if this supplier is known to match no documents. May do the I/O needed to find out
   * (for example resolve a term in the terms dictionary) but must not build the expensive parts of a
   * scorer. Must be idempotent.
   */
  abstract boolean isKnownEmpty() throws IOException;
}
