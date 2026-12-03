create table workspaces (
  id uuid primary key,
  name varchar(120) not null,
  created_at timestamptz not null default now()
);

create table workspace_members (
  workspace_id uuid not null references workspaces(id) on delete cascade,
  subject varchar(200) not null,
  role varchar(20) not null check (role in ('OWNER', 'MEMBER')),
  created_at timestamptz not null default now(),
  primary key (workspace_id, subject)
);

create table documents (
  id uuid primary key,
  source varchar(500) not null,
  created_at timestamptz not null default now(),
  workspace_id uuid not null references workspaces(id),
  document_type varchar(20) not null
);

create table chunks (
  id uuid primary key,
  document_id uuid not null references documents(id) on delete cascade,
  content text not null
);
