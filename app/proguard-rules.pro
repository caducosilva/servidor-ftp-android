# O servidor roda inteiro em código próprio; nada é chamado por reflexão.
# Mantém apenas os nomes que aparecem no manifesto (o AGP já faz isso) e
# silencia avisos de classes JSSE que não existem no Android.
-dontwarn javax.naming.**
-dontwarn org.conscrypt.**
