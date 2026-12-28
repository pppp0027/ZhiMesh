-- Use the S1-B roles, isolated user, character and direct model fixture.
\i /baseline.sql
UPDATE adi_ai_model SET name = 's1c-chat', title = 'S1-C' WHERE platform = 'stub';
