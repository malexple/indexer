# Third-party software

Indexer.jar bundles the libraries below. Each remains under its own license.

| Library | Version | License |
|---|---|---|
| JavaParser (javaparser-symbol-solver-core and javaparser-core) | 3.28.2 | Apache-2.0 (dual-licensed with LGPL-3.0; this project uses it under Apache-2.0) |
| SQLite JDBC (org.xerial:sqlite-jdbc, includes native SQLite libraries) | 3.53.2.0 | Apache-2.0; see the project's NOTICE for bundled components |
| picocli | 4.7.7 | Apache-2.0 |
| SnakeYAML | 2.6 | Apache-2.0 |
| tree-sitter Java binding (io.github.bonede:tree-sitter, from tree-sitter-ng; includes the tree-sitter runtime and native libraries) | 0.24.4 | MIT; text below |
| PHP grammar (io.github.bonede:tree-sitter-php, the tree-sitter-php grammar) | 0.23.11 | MIT; text below |

Apache License 2.0 text: https://www.apache.org/licenses/LICENSE-2.0

## tree-sitter, its Java binding and the PHP grammar: The MIT License (MIT)

- tree-sitter (C runtime): Copyright (c) 2018 Max Brunsfeld
- tree-sitter-php (grammar): Copyright (c) 2017 Josh Vera, GitHub; Copyright (c) 2019 Max Brunsfeld, Amaan Qureshi,
  Christian Frøystad, Caleb White
- tree-sitter-ng (Java binding, io.github.bonede): MIT; its notice is in
  https://github.com/bonede/tree-sitter-ng/blob/main/LICENSE

Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated
documentation files (the "Software"), to deal in the Software without restriction, including without limitation the
rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, and to permit
persons to whom the Software is furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all copies or substantial portions of the
Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE
WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR
COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR
OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
