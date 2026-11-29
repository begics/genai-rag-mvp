# M2 Study Guide: Advanced Retrieval and Evaluation

This compact evaluation fixture covers retrieval candidates, rank fusion,
reranking, and recall.

## Retrieval and candidate generation

Lexical retrieval matches terms and is useful for exact names, while dense
retrieval uses embeddings to find semantically similar passages. Hybrid
retrieval combines candidates from both approaches.

## Fusion and reranking

Reciprocal Rank Fusion combines ranked result lists; its rank constant is
separate from the number of results requested. A reranker reads the question
and each candidate passage together, then reorders the shortlist. It cannot
recover relevant evidence that was absent from every candidate list.

## Evaluation

Candidate recall measures whether relevant evidence was retrieved. Answer
faithfulness and correctness are separate checks; an answer should be grounded
in the retrieved passages, and unanswerable questions should be allowed to
abstain.
