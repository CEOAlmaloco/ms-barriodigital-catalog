-- Permisos DML del usuario de aplicacion (${app_user}); se reaplica si cambia este archivo.
GRANT SELECT, INSERT, UPDATE, DELETE ON PROCEDURE_TYPES TO ${app_user};
GRANT SELECT, INSERT, UPDATE, DELETE ON OUTBOX_EVENTS TO ${app_user};
