# Third-Party Components

Deep Reader itself is MIT licensed (see [LICENSE](LICENSE)). The components
below are distributed with Deep Reader and require separate attribution.

## English lemmatization dictionary

- Source: `michmech/lemmatization-lists`
  (https://github.com/michmech/lemmatization-lists).
- Distribution: the English word lists are bundled as part of the golem v4
  English dictionary pack (`github.com/aaaton/golem/v4/dicts/en`, MIT).
- License: Open Data Commons Open Database License (ODbL) 1.0.
- Used in: the Go backend lemmatizer and the Android core module dictionary
  `android/core/src/main/resources/lemma/en_lemmas.tsv.gz`.
- Changes: the lists are redistributed as a gzipped two-column TSV mapping an
  inflected form to its lemma.

The full ODbL 1.0 text ships with the Android app at
`android/app/src/main/assets/licenses/lemmatization-lists-ODbL.txt`.
