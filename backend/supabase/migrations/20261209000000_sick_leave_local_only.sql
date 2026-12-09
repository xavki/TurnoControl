-- 0.4.0, owner decision D4-1 (docs/ARQUITECTURA_0.4.0.md §8.4): sick leave never leaves the device. The app never
-- sends it (a request carrying it cannot even be built); this is the server-side defence in depth:
--   * turno.day_error refuses any SICK_LEAVE day, so sync_push answers REJECTED and writes nothing;
--   * any sick-leave data the server might hold is removed in this same transaction: current records, replaced
--     versions in record_history and stored results in applied_mutations (a CONFLICT result embeds the remote payload).
--     None is expected: sick leave was never synchronized in production. A resent old operation is then executed
--     again and, being a sick-leave day, REJECTED.
-- Additive and idempotent: no table, column, role or privilege changes.

create or replace function turno.day_error(record_key text, payload text) returns text
language plpgsql immutable security invoker set search_path = '' as $$
declare
  parts text[] := string_to_array(payload, '|');
  item text; m text[]; s int; e int; previous_end int := -1; total int := 0; n int := 0;
begin
  if array_length(parts, 1) is distinct from 5 or parts[1] <> '1' then return 'formato de día no admitido'; end if;
  if not turno.valid_date(record_key) or parts[2] <> record_key then return 'la clave no coincide con la fecha'; end if;
  if parts[3] = 'SICK_LEAVE' then return 'una baja médica no se sincroniza'; end if;
  if parts[3] not in ('WORK','FREE','VACATION') then return 'tipo de día no admitido'; end if;
  if parts[4] not in ('MANUAL','OCR_REVIEWED') then return 'origen no admitido'; end if;
  if parts[3] <> 'WORK' then return case when parts[5] = '' then null else 'solo un día de trabajo lleva intervalos' end; end if;
  if parts[5] = '' then return 'un día de trabajo necesita intervalos'; end if;
  foreach item in array string_to_array(parts[5], ',') loop
    n := n + 1;
    if n > 8 then return 'demasiados intervalos'; end if;
    m := regexp_match(item, '^(\d{2}):(\d{2})\+([01])-(\d{2}):(\d{2})\+([01]):([NE])$');
    if m is null or m[1]::int > 23 or m[2]::int > 59 or m[4]::int > 23 or m[5]::int > 59 then return 'intervalo no válido'; end if;
    s := m[3]::int * 1440 + m[1]::int * 60 + m[2]::int;
    e := m[6]::int * 1440 + m[4]::int * 60 + m[5]::int;
    if n = 1 and m[3] <> '0' then return 'el turno pertenece al día en que empieza'; end if;
    if e <= s or e - s > 1440 then return 'duración no válida'; end if;
    if s < previous_end then return 'intervalos solapados o desordenados'; end if;
    previous_end := e; total := total + (e - s);
  end loop;
  if total > 1440 then return 'más de 24 horas en un día'; end if;
  return null;
end $$;

delete from turno.records where entity = 'SCHEDULED_DAY' and split_part(payload, '|', 3) = 'SICK_LEAVE';
delete from turno.record_history where entity = 'SCHEDULED_DAY' and split_part(payload, '|', 3) = 'SICK_LEAVE';
delete from turno.applied_mutations where result::text like '%|SICK_LEAVE|%';
