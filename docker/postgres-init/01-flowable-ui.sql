-- Separate database for the Flowable Modeler (flowable-ui service in docker-compose.yml),
-- so designer models never mix with the app's "flowable" database.
-- PostgreSQL runs this only when its data volume is first created.
CREATE DATABASE flowable_ui OWNER flowable;
