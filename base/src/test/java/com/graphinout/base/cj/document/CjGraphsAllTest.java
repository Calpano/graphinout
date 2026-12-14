package com.graphinout.base.cj.document;

import org.junit.jupiter.api.Test;

import java.io.IOException;

import static com.google.common.truth.Truth.assertThat;

/** {@code graphsAll()}, and so {@code nodesAll()} and {@code edgesAll()}, reach graphs at any depth. */
class CjGraphsAllTest {

    @Test
    void deeplyNestedGraphs() throws IOException {
        String json = """
                {"graphs": [{"id": "g1", "nodes": [{"id": "n1"}], "graphs": [
                  {"id": "g2", "nodes": [{"id": "n2"}], "graphs": [
                    {"id": "g3", "nodes": [{"id": "n3"}], "edges": [{"endpoints": [{"node": "n3"}, {"node": "n1"}]}], "graphs": [
                      {"id": "g4", "nodes": [{"id": "n4", "graphs": [{"id": "g5", "nodes": [{"id": "n5"}]}]}]}
                    ]}
                  ]}
                ]}]}
                """;
        ICjDocument doc = CjDocuments.parseCjJsonString("test", json);
        assertThat(doc.graphsAll().map(ICjGraph::id).toList()).containsExactly("g1", "g2", "g3", "g4", "g5").inOrder();
        assertThat(doc.nodesAll().map(ICjNode::id).toList()).containsExactly("n1", "n2", "n3", "n4", "n5");
        assertThat(doc.edgesAll().count()).isEqualTo(1);
    }

}
