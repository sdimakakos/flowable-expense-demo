-- Demo roles and users. LOCAL DEMO ONLY: every user's password is "demo".
-- Remove or replace this migration before using the app anywhere real.

insert into app_role (name, description) values ('EMPLOYEE', 'Can submit expenses and see their own');
insert into app_role (name, description) values ('MANAGER',  'Can see all expenses and approve or reject them');

-- Password hashes: BCrypt of "demo", generated with Spring Security's BCryptPasswordEncoder
insert into app_user (username, password) values ('anna',  '{bcrypt}$2a$10$4Qtn/Z12GVG/0gPfqbDQf.1VoIGYnSJN9ulzJUeE9FqSj7Cc/rVf.');
insert into app_user (username, password) values ('nikos', '{bcrypt}$2a$10$4Qtn/Z12GVG/0gPfqbDQf.1VoIGYnSJN9ulzJUeE9FqSj7Cc/rVf.');
insert into app_user (username, password) values ('maria', '{bcrypt}$2a$10$4Qtn/Z12GVG/0gPfqbDQf.1VoIGYnSJN9ulzJUeE9FqSj7Cc/rVf.');

-- anna, nikos: employees. maria: employee and manager.
insert into app_user_role (user_id, role_id)
select u.id, r.id from app_user u, app_role r
where (u.username in ('anna', 'nikos', 'maria') and r.name = 'EMPLOYEE')
   or (u.username = 'maria' and r.name = 'MANAGER');
