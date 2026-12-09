-- 0.4.0 fix found in the device test (2026-12-09): with closed sign-up (D4-6) accounts are created by the operator
-- (scripts/create-account.sh -> GoTrue /admin/users). GoTrue records that `user_signedup` audit entry with the
-- operator as actor (`actor_id` = nil UUID, `actor_username` = service_role) and the account in `traits`
-- (`user_id`, `user_email`). erase_account only removed entries whose actor was the account, so the e-mail address
-- survived the deletion. Entries ABOUT the account are now removed too. Same signature, owner and privileges
-- (create or replace keeps them); additive, no data of other accounts is touched.
create or replace function turno_ops.erase_account(p_account uuid, p_records int, p_history int, p_mutations int) returns int
language plpgsql volatile security definer set search_path = '' as $$
declare n_audit int;
begin
  delete from auth.audit_log_entries a
   where a.payload->>'actor_id' = p_account::text or a.payload->'traits'->>'user_id' = p_account::text;
  get diagnostics n_audit = row_count;
  delete from auth.flow_state f where f.user_id = p_account;
  delete from auth.refresh_tokens r where r.user_id = p_account::text;
  delete from auth.users u where u.id = p_account;
  insert into turno_ops.account_deletions(records, history, mutations, audit) values (p_records, p_history, p_mutations, n_audit);
  return n_audit;
end $$;
