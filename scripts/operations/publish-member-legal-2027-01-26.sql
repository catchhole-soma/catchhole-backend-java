-- 공고 배포 확인 후 2027-01-26 00:00 KST부터 psql -X -v ON_ERROR_STOP=1 -f 로 실행한다.
-- 가입 이력은 기존 문서 ID를 유지한다. 마지막 조회에서 두 문서의 상태와 해시를 대조한다.
BEGIN;
SET LOCAL lock_timeout = '5s';
LOCK TABLE legal_documents IN SHARE ROW EXCLUSIVE MODE;
LOCK TABLE paid_terms IN SHARE MODE;

DO $publish$
DECLARE
    cutoff CONSTANT timestamp := timestamp '2027-01-26 00:00:00';
    target_version CONSTANT text := 'paid-v1-f1958747912a';
    now_kst timestamp := clock_timestamp() AT TIME ZONE 'Asia/Seoul';
    source paid_terms%ROWTYPE;
    expected record;
    previous legal_documents%ROWTYPE;
    current_doc legal_documents%ROWTYPE;
    retired_count integer := 0;
BEGIN
    IF now_kst < cutoff THEN
        RAISE EXCEPTION 'Publication is scheduled for 2027-01-26 00:00 KST';
    END IF;

    SELECT * INTO STRICT source FROM paid_terms
    WHERE effective_at <= now_kst ORDER BY effective_at DESC LIMIT 1;
    IF source.version <> target_version THEN
        RAISE EXCEPTION 'Unexpected paid terms version';
    END IF;

    FOR expected IN
        SELECT * FROM (VALUES
            (3, 'TERMS_OF_SERVICE',
             'b4347418611752171759d3fcc4f113d91bb8654b4496294f119505f2a77fad89',
             '17ca4d6c560244309ffc5736bf20df8b75448951e22048d014c52dfee5db7e56', source.terms),
            (4, 'PRIVACY_POLICY',
             'b5ec7d1af3633c53ec917ccc41c14f29612848dc5a627c48c0f17214c785c3f0',
             '6d003d7d38ea8fbfe99effa89a4e31da44a276f6c4da4e2ed1502879d6f8c2f2', source.privacy)
        ) AS documents(old_id, kind, old_hash, new_hash, markdown)
    LOOP
        SELECT * INTO STRICT previous FROM legal_documents
        WHERE id = expected.old_id AND document_type = expected.kind
          AND locale = 'ko-KR' AND document_version = '2026-08-24'
          AND content_hash = expected.old_hash
          AND encode(sha256(convert_to(content_markdown, 'UTF8')), 'hex') = expected.old_hash;
        IF encode(sha256(convert_to(expected.markdown, 'UTF8')), 'hex') <> expected.new_hash THEN
            RAISE EXCEPTION 'Unexpected source hash for %', expected.kind;
        END IF;

        IF previous.status = 'PUBLISHED' THEN
            UPDATE legal_documents SET status = 'RETIRED', retired_at = now_kst, updated_at = now_kst
            WHERE id = previous.id;
            INSERT INTO legal_documents (
                document_type, locale, document_version, title, content_markdown, content_hash,
                status, effective_date, published_at, created_at, updated_at
            ) VALUES (
                expected.kind, 'ko-KR', target_version, previous.title, expected.markdown, expected.new_hash,
                'PUBLISHED', cutoff::date, now_kst, now_kst, now_kst
            );
        ELSIF previous.status = 'RETIRED' THEN
            retired_count := retired_count + 1;
        ELSE
            RAISE EXCEPTION 'Unexpected previous status for %', expected.kind;
        END IF;

        SELECT * INTO STRICT current_doc FROM legal_documents
        WHERE document_type = expected.kind AND locale = 'ko-KR' AND status = 'PUBLISHED'
          AND document_version = target_version AND effective_date = cutoff::date
          AND content_hash = expected.new_hash AND content_markdown = expected.markdown
          AND published_at >= cutoff;
        IF previous.status = 'RETIRED' AND previous.retired_at <> current_doc.published_at THEN
            RAISE EXCEPTION 'Unexpected retirement time for %', expected.kind;
        END IF;
    END LOOP;
    IF retired_count = 1 THEN
        RAISE EXCEPTION 'Partial publication detected';
    END IF;
END
$publish$;

SELECT id, document_type, document_version, status, effective_date, content_hash
FROM legal_documents
WHERE locale = 'ko-KR' AND (id IN (3, 4) OR status = 'PUBLISHED')
ORDER BY id;
COMMIT;
