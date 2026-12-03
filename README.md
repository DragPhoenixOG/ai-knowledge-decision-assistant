# AI Knowledge & Decision Assistant

A multi-tenant SaaS: an organization signs up, uploads PDFs as its knowledge base, and gets an
embeddable chat assistant that answers visitor questions from **that organization's documents
only**.

Every answer combines two kinds of AI, kept deliberately separate:

1. **LLM (Claude on Amazon Bedrock)** — question understanding/decomposition and final grounded
   answer generation.
2. **System 1 decision models (Easy Rules)** — fast, deterministic Boolean / Choice / Score rules
   evaluated in plain Java, never via an LLM call.

> Status: work in progress — see [`PROGRESS.md`](PROGRESS.md). Full setup, architecture, and
> security documentation will be written in Phase 13.

## Quick start (so far)

```bash
cp .env.example .env        # then edit values
docker compose up -d postgres
```

## Stack

Java 21 · Spring Boot 3 · PostgreSQL 16 + pgvector · Apache PDFBox · Amazon Bedrock
(Titan Text Embeddings v2, Claude) · Easy Rules · React + Vite
