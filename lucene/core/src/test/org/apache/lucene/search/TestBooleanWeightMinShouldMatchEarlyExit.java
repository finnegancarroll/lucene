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
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field;
import org.apache.lucene.document.StringField;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexReader;
import org.apache.lucene.index.LeafReaderContext;
import org.apache.lucene.index.Term;
import org.apache.lucene.search.BooleanClause.Occur;
import org.apache.lucene.store.Directory;
import org.apache.lucene.tests.index.RandomIndexWriter;
import org.apache.lucene.tests.util.LuceneTestCase;

/**
 * When the SHOULD clauses cannot reach minimumNumberShouldMatch in a segment, {@link BooleanWeight}
 * must not build suppliers for the other (possibly expensive) clauses.
 */
public class TestBooleanWeightMinShouldMatchEarlyExit extends LuceneTestCase {

  /** Matches all docs and counts how many times a ScorerSupplier was requested. */
  private static final class CountingQuery extends Query {
    final AtomicInteger supplierCalls = new AtomicInteger();

    @Override
    public Weight createWeight(IndexSearcher searcher, ScoreMode scoreMode, float boost) {
      return new ConstantScoreWeight(this, boost) {
        @Override
        public ScorerSupplier scorerSupplier(LeafReaderContext context) throws IOException {
          supplierCalls.incrementAndGet();
          int maxDoc = context.reader().maxDoc();
          return ConstantScoreScorerSupplier.fromIterator(
              DocIdSetIterator.all(maxDoc), score(), scoreMode, maxDoc);
        }

        @Override
        public boolean isCacheable(LeafReaderContext ctx) {
          return false;
        }
      };
    }

    @Override
    public void visit(QueryVisitor visitor) {
      visitor.visitLeaf(this);
    }

    @Override
    public String toString(String field) {
      return "counting";
    }

    @Override
    public boolean equals(Object other) {
      return this == other;
    }

    @Override
    public int hashCode() {
      return System.identityHashCode(this);
    }
  }

  private Directory dir;
  private IndexReader reader;
  private IndexSearcher searcher;

  @Override
  public void setUp() throws Exception {
    super.setUp();
    dir = newDirectory();
    try (RandomIndexWriter w = new RandomIndexWriter(random(), dir)) {
      for (int i = 0; i < 10; i++) {
        Document doc = new Document();
        doc.add(new StringField("f", "present", Field.Store.NO));
        w.addDocument(doc);
      }
    }
    reader = DirectoryReader.open(dir);
    searcher = new IndexSearcher(reader);
    searcher.setQueryCache(null);
  }

  @Override
  public void tearDown() throws Exception {
    reader.close();
    dir.close();
    super.tearDown();
  }

  private static Query term(String value) {
    return new TermQuery(new Term("f", value));
  }

  /** Builds a scorer on every segment and counts matches (bypasses Weight#count shortcuts). */
  private int matches(Query q, ScoreMode scoreMode) throws IOException {
    Weight w = searcher.createWeight(searcher.rewrite(q), scoreMode, 1f);
    int n = 0;
    for (LeafReaderContext ctx : reader.leaves()) {
      ScorerSupplier ss = w.scorerSupplier(ctx);
      if (ss == null) {
        continue;
      }
      DocIdSetIterator it = ss.get(Long.MAX_VALUE).iterator();
      while (it.nextDoc() != DocIdSetIterator.NO_MORE_DOCS) {
        n++;
      }
    }
    return n;
  }

  private Query filterWithShoulds(CountingQuery counting, Query... shoulds) {
    BooleanQuery.Builder b = new BooleanQuery.Builder().add(counting, Occur.FILTER);
    for (Query s : shoulds) {
      b.add(s, Occur.SHOULD);
    }
    return b.setMinimumNumberShouldMatch(1).build();
  }

  public void testAllShouldTermsAbsentSkipsExpensiveFilter() throws IOException {
    for (ScoreMode mode : ScoreMode.values()) {
      CountingQuery counting = new CountingQuery();
      assertEquals(0, matches(filterWithShoulds(counting, term("a"), term("b")), mode));
      assertEquals("filter was built (" + mode + ")", 0, counting.supplierCalls.get());
    }
  }

  public void testBoostedAndConstantScoreTermsAreUnwrapped() throws IOException {
    CountingQuery counting = new CountingQuery();
    Query q =
        filterWithShoulds(
            counting,
            new BoostQuery(term("a"), 10f),
            new BoostQuery(new ConstantScoreQuery(term("b")), 0f));
    assertEquals(0, matches(q, ScoreMode.TOP_SCORES));
    assertEquals(0, counting.supplierCalls.get());
  }

  public void testOnePresentShouldTermStillBuildsFilter() throws IOException {
    CountingQuery counting = new CountingQuery();
    Query q = filterWithShoulds(counting, term("a"), term("present"));
    assertEquals(10, matches(q, ScoreMode.COMPLETE));
    assertTrue(counting.supplierCalls.get() > 0);
  }

  public void testNonTermShouldClauseIsAssumedToMatch() throws IOException {
    CountingQuery counting = new CountingQuery();
    // a prefix query is not a single term: we cannot tell, so the filter must still be built
    Query q = filterWithShoulds(counting, term("a"), new PrefixQuery(new Term("f", "zzz")));
    assertEquals(0, matches(q, ScoreMode.COMPLETE_NO_SCORES));
    assertTrue(counting.supplierCalls.get() > 0);
  }

  // Note: with minShouldMatch == number of SHOULD clauses BooleanQuery#rewrite turns them into
  // required clauses before BooleanWeight sees them, so these tests use more SHOULD clauses than
  // minShouldMatch where that matters.
  public void testMinShouldMatchAboveNumberOfShouldClauses() throws IOException {
    CountingQuery counting = new CountingQuery();
    Query q =
        new BooleanQuery.Builder()
            .add(counting, Occur.FILTER)
            .add(term("present"), Occur.SHOULD)
            .setMinimumNumberShouldMatch(2)
            .build();
    assertEquals(0, matches(q, ScoreMode.COMPLETE));
    assertEquals(0, counting.supplierCalls.get());
  }

  public void testMinShouldMatchTwoWithOnlyOnePresent() throws IOException {
    CountingQuery counting = new CountingQuery();
    Query q =
        new BooleanQuery.Builder()
            .add(counting, Occur.FILTER)
            .add(term("present"), Occur.SHOULD)
            .add(term("a"), Occur.SHOULD)
            .add(term("b"), Occur.SHOULD)
            .setMinimumNumberShouldMatch(2)
            .build();
    assertEquals(0, matches(q, ScoreMode.COMPLETE));
    assertEquals(0, counting.supplierCalls.get());
  }

  public void testNoMinShouldMatchIsUnchanged() throws IOException {
    CountingQuery counting = new CountingQuery();
    Query q =
        new BooleanQuery.Builder().add(counting, Occur.FILTER).add(term("a"), Occur.SHOULD).build();
    assertEquals(10, matches(q, ScoreMode.COMPLETE_NO_SCORES));
    assertTrue(counting.supplierCalls.get() > 0);
  }

  public void testRandomizedAgainstBruteForce() throws IOException {
    String[] vals = {"present", "a", "b", "c"};
    for (int iter = 0; iter < 200; iter++) {
      BooleanQuery.Builder b = new BooleanQuery.Builder();
      int shoulds = 1 + random().nextInt(4);
      for (int i = 0; i < shoulds; i++) {
        Query t = term(vals[random().nextInt(vals.length)]);
        switch (random().nextInt(3)) {
          case 0 -> b.add(t, Occur.SHOULD);
          case 1 -> b.add(new BoostQuery(t, random().nextFloat() * 5), Occur.SHOULD);
          default -> b.add(new ConstantScoreQuery(t), Occur.SHOULD);
        }
      }
      if (random().nextBoolean()) {
        b.add(MatchAllDocsQuery.INSTANCE, random().nextBoolean() ? Occur.FILTER : Occur.MUST);
      }
      b.setMinimumNumberShouldMatch(random().nextInt(shoulds + 1));
      Query q = b.build();
      int expected = bruteForceCount(q);
      for (ScoreMode mode : ScoreMode.values()) {
        assertEquals(q.toString(), expected, matches(q, mode));
      }
      assertEquals(q.toString(), expected, searcher.count(q));
    }
  }

  /** Counts matches via Weight#explain, which does not use the scorer supplier path. */
  private int bruteForceCount(Query q) throws IOException {
    int count = 0;
    Weight w = searcher.createWeight(searcher.rewrite(q), ScoreMode.COMPLETE, 1f);
    for (LeafReaderContext ctx : reader.leaves()) {
      for (int doc = 0; doc < ctx.reader().maxDoc(); doc++) {
        if (w.explain(ctx, doc).isMatch()) {
          count++;
        }
      }
    }
    return count;
  }
}
