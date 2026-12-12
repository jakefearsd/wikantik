# Wikantik IT — Custom JDBC Configuration (editor half)

Integration test WAR for a Wikantik instance configured with JDBC-backed
user management and authentication. Used by the Selenide test suite as the
deployment target for JDBC authentication integration tests.

This module runs the editor group of that suite (the classes listed in
`wikantik-it-tests/src/main/resources/it/editor-suite-classes.txt`); `wikantik-it-test-custom-jdbc`
runs the rest, so the two run concurrently.
