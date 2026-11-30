# Invalid upload sample files

These files deliberately have extensions that do not match their contents.
`DocumentUploadServiceTest` submits them to the upload validator and verifies
that they are rejected before object storage is called. They are separate from
the RAGAS corpus: malformed files are pipeline/upload failures, not answer
quality evaluation inputs.
