-- Os agentes que já estão em grupos ganham o nome novo. O app o mostra na próxima vez que se atualizar.
UPDATE users SET name = CASE agent
    WHEN 'familia' THEN 'Lia (IA)'
    WHEN 'financas' THEN 'Nico (IA)'
    WHEN 'viagens' THEN 'Malu (IA)'
    WHEN 'festas' THEN 'Gui (IA)'
    WHEN 'estudos' THEN 'Nina (IA)'
    ELSE name
END WHERE agent IS NOT NULL;
