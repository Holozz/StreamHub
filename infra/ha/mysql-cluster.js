// Only use with the fresh, isolated HA volumes created by this Compose project.
const password = os.getenv('HA_MYSQL_ROOT_PASSWORD');
const appPassword = os.getenv('HA_DB_PASSWORD');
function connect(host) { return {scheme:'mysql',host:host,port:3306,user:'root',password:password}; }
shell.connect(connect('mysql-1'));
let cluster;
try { cluster = dba.getCluster('streamhub'); }
catch (e) {
  for (let i=1;i<=3;i++) dba.configureInstance(connect('mysql-'+i));
  cluster = dba.createCluster('streamhub', {gtidSetIsComplete:true});
}
const topology = cluster.status().defaultReplicaSet.topology;
for (let i=2;i<=3;i++) {
  if (!topology['mysql-'+i+':3306']) cluster.addInstance(connect('mysql-'+i), {recoveryMethod:'clone'});
}
session.runSql('CREATE DATABASE IF NOT EXISTS streamhub');
session.runSql("CREATE USER IF NOT EXISTS 'streamhub'@'%' IDENTIFIED BY ?", [appPassword]);
session.runSql("GRANT ALL ON streamhub.* TO 'streamhub'@'%'");
print(JSON.stringify(cluster.status()));
